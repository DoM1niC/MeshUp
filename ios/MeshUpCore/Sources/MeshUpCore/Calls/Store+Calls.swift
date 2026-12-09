import Foundation

/// Ausgang eines Anrufs (CallStatus der App, Werte wie gespeichert).
public enum CallStatus: Int, Sendable, Codable {
    case completed = 0
    case missed = 1
    case declined = 2
    case failed = 3

    /// Was mehr sagt (OwnCalls.rank): angenommen schlägt abgelehnt schlägt verpasst schlägt fehlgeschlagen.
    var rank: Int {
        switch self {
        case .completed: return 3
        case .declined: return 2
        case .missed: return 1
        case .failed: return 0
        }
    }
}

/// Ein Eintrag der Anrufliste (CallEntity der App). [groupId] = Gruppenanruf (kommt mit den Gruppen).
public struct CallLogEntry: Sendable, Equatable, Identifiable {
    public var id: String
    public var peerKey: String
    public var outgoing: Bool
    public var startedAt: Int64
    public var durationSec: Int
    public var status: CallStatus
    public var video: Bool
    public var groupId: String?

    public init(id: String, peerKey: String, outgoing: Bool, startedAt: Int64, durationSec: Int, status: CallStatus, video: Bool,
                groupId: String? = nil) {
        self.id = id
        self.peerKey = peerKey
        self.outgoing = outgoing
        self.startedAt = startedAt
        self.durationSec = durationSec
        self.status = status
        self.video = video
        self.groupId = groupId
    }

    /// Ein verpasster eingehender Anruf steht ungelesen am Chat (OwnCalls.unread).
    public var unread: Bool { !outgoing && status == .missed }

    /// Gruppenanruf (nicht: Anruf in einem Netz-Chat, der trägt den Chat ebenfalls in [groupId]).
    public var groupCall: Bool { groupId.map { !$0.isNetChat } ?? false }

    /// Eintrag im Chat: Systemnachricht „call-<id>“ mit diesem Text (CallLogText in der App macht daraus „Verpasster Anruf“ …);
    /// Gruppenanrufe mit „:g“ dahinter.
    public var chatText: String { "call:\(status.rawValue):\(video ? 1 : 0):\(durationSec)" + (groupCall ? ":g" : "") }

    /// Aus dem Text eines Chat-Eintrags (nil = kein Anruf).
    public static func parse(chatText text: String) -> (status: CallStatus, video: Bool, durationSec: Int, group: Bool)? {
        guard text.hasPrefix("call:") else { return nil }
        let parts = text.dropFirst(5).split(separator: ":")
        guard parts.count == 3 || (parts.count == 4 && parts[3] == "g"), let s = Int(parts[0]).flatMap(CallStatus.init), let d = Int(parts[2]) else { return nil }
        return (s, parts[1] == "1", d, parts.count == 4)
    }
}

extension Store {
    /// Tabellen und Spalten des Bereichs Anrufe, Funkgerät und Notruf: benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let callMigrations: [(name: String, statements: [String])] = [
        ("calls-1", [
            // Anrufliste (CallEntity der App); seen = in der Anrufliste angesehen (verpasste zählen bis dahin).
            """
            CREATE TABLE IF NOT EXISTS calls(
              id TEXT PRIMARY KEY, peer TEXT NOT NULL, outgoing INTEGER NOT NULL, started_at INTEGER NOT NULL,
              duration INTEGER NOT NULL DEFAULT 0, status INTEGER NOT NULL, video INTEGER NOT NULL DEFAULT 0, group_id TEXT,
              seen INTEGER NOT NULL DEFAULT 1)
            """,
            "CREATE INDEX IF NOT EXISTS calls_started ON calls(started_at)",
            // Notrufe: eigene (own = 1) und empfangene, je Absender und ID; der letzte Stand als JSON (SosRecord).
            """
            CREATE TABLE IF NOT EXISTS sos(
              id TEXT NOT NULL, sender TEXT NOT NULL, own INTEGER NOT NULL DEFAULT 0, started_at INTEGER NOT NULL,
              updated_at INTEGER NOT NULL, ended INTEGER NOT NULL DEFAULT 0, state TEXT NOT NULL, PRIMARY KEY(id, sender))
            """,
        ]),
        ("calls-2", [
            // Aus der Anrufliste gelöschte Anrufe (call_deletions der App): ID → seit wann; „*“ = ganze Liste bis zu diesem Beginn.
            "CREATE TABLE IF NOT EXISTS call_deletions(id TEXT PRIMARY KEY, at INTEGER NOT NULL)",
        ]),
    ]

    /// „Anrufliste löschen“ in call_deletions (CallDeletionEntity.ALL).
    static let allCallsDeleted = "*"

    // ---------------------------------------------------------------- Anrufliste

    /// Anruf eintragen – nach dem Maß der App (OwnCalls.logged): Ein Eintrag wird nie schlechter. Liefert, was jetzt dasteht.
    @discardableResult
    func logCall(_ new: CallLogEntry) -> CallLogEntry {
        (try? db.transaction { () -> CallLogEntry in
            let existing = call(new.id)
            var result = new
            if let existing {
                let better = new.status.rank > existing.status.rank ||
                    (new.status == .completed && existing.status == .completed && new.durationSec > existing.durationSec)
                if !better { return existing }
                result.startedAt = existing.startedAt
                result.video = existing.video || new.video
            }
            // Aus der Anrufliste gelöscht: dort nicht wieder (der Hinweis im Chat bleibt wie sonst).
            if callDeleted(result.id, startedAt: result.startedAt) { return result }
            try db.execute("""
                INSERT OR REPLACE INTO calls(id, peer, outgoing, started_at, duration, status, video, group_id, seen)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, [.text(result.id), .text(result.peerKey), .bool(result.outgoing), .int(result.startedAt), .int(Int64(result.durationSec)),
                      .int(Int64(result.status.rawValue)), .bool(result.video), .optionalText(result.groupId), .bool(!result.unread)])
            return result
        }) ?? new
    }

    public func call(_ id: String) -> CallLogEntry? {
        (try? db.query("SELECT * FROM calls WHERE id = ?", [.text(id)]))?.first.map(Store.callEntry)
    }

    /// Anrufliste, neueste zuerst.
    public func calls(limit: Int = 300) -> [CallLogEntry] {
        ((try? db.query("SELECT * FROM calls ORDER BY started_at DESC LIMIT ?", [.int(Int64(limit))])) ?? []).map(Store.callEntry)
    }

    /// Verpasste Anrufe, die noch niemand in der Anrufliste gesehen hat.
    public func unseenMissedCalls() -> Int {
        Int((try? db.query("SELECT COUNT(*) AS n FROM calls WHERE seen = 0"))?.first?.int("n") ?? 0)
    }

    public func markCallsSeen() {
        try? db.execute("UPDATE calls SET seen = 1 WHERE seen = 0")
    }

    /// Anrufe aus der Anrufliste löschen und merken, damit sie weder ein verspätetes Ereignis noch der Verlauf einer Bridge
    /// zurückbringt (ChatRepository.deleteCalls). Die Hinweise in den Chats bleiben.
    public func deleteCalls(_ ids: [String]) {
        let now = Store.now()
        try? db.transaction {
            for id in Set(ids) where !id.isEmpty && id.count <= Store.maxCallId {
                try db.execute("DELETE FROM calls WHERE id = ?", [.text(id)])
                try db.execute("INSERT OR REPLACE INTO call_deletions(id, at) VALUES(?, ?)", [.text(id), .int(now)])
            }
        }
    }

    /// „Anrufliste löschen“: alle bis zum Beginn des jüngsten Eintrags (ein gerade laufender Anruf kommt danach wie sonst).
    public func clearCalls() {
        try? db.transaction {
            guard let upTo = try db.query("SELECT MAX(started_at) AS m FROM calls").first?.int("m"), upTo > 0 else { return }
            try db.execute("DELETE FROM calls WHERE started_at <= ?", [.int(upTo)])
            try db.execute("""
                INSERT INTO call_deletions(id, at) VALUES(?, ?)
                ON CONFLICT(id) DO UPDATE SET at = MAX(at, excluded.at)
                """, [.text(Store.allCallsDeleted), .int(upTo)])
        }
    }

    /// Aus der Anrufliste gelöscht (OwnCalls.deleted)? Einzeln bzw. mit der ganzen Liste, die bis [startedAt] reichte.
    public func callDeleted(_ id: String, startedAt: Int64) -> Bool {
        let rows = (try? db.query("SELECT id, at FROM call_deletions WHERE id IN (?, ?)", [.text(id), .text(Store.allCallsDeleted)])) ?? []
        return rows.contains { r in r.text("id") == id || (r.text("id") == Store.allCallsDeleted && startedAt <= r.int("at")) }
    }

    /// Längste Anruf-ID (auch Netz-Anrufe), die [deleteCalls] annimmt.
    static let maxCallId = 512

    static func callEntry(_ r: SQLiteDatabase.Row) -> CallLogEntry {
        CallLogEntry(id: r.text("id") ?? "", peerKey: r.text("peer") ?? "", outgoing: r.bool("outgoing"), startedAt: r.int("started_at"),
                     durationSec: Int(r.int("duration")), status: CallStatus(rawValue: Int(r.int("status"))) ?? .failed, video: r.bool("video"),
                     groupId: r.text("group_id"))
    }

    /// Den Hinweis im Chat schreiben bzw. erneuern (ChatRepository.logCall): Systemnachricht „call-<id>“ zur Zeit des Anrufs.
    func writeCallMessage(_ call: CallLogEntry) {
        let id = "call-" + call.id
        let chat = call.groupId ?? call.peerKey
        let m = ChatMessage(id: id, chat: chat, outgoing: call.outgoing, kind: .system, text: call.chatText, sentAt: call.startedAt,
                            receivedAt: call.startedAt, status: .read, read: !call.unread, replyTo: nil, expiresAt: 0, edited: false,
                            deleted: false)
        if !insert(m) {
            try? db.execute("UPDATE messages SET text = ?, read = CASE WHEN ? THEN 1 ELSE read END WHERE chat = ? AND id = ?",
                            [.text(call.chatText), .bool(!call.unread), .text(chat), .text(id)])
        }
    }
}
