import Foundation

/// Geplante Nachrichten mit Antwort, Thread, Erwähnungen und Medien (scheduled_messages der App): Spalten der Migration
/// „scheduled-1“ (angehängt an chatMigrations in Store+Chats.swift) an der Tabelle scheduled.
extension Store {
    static let scheduledMigrations: [(name: String, statements: [String])] = [
        (name: "scheduled-1", statements: [
            "ALTER TABLE scheduled ADD COLUMN sch_reply_to TEXT",
            "ALTER TABLE scheduled ADD COLUMN sch_thread TEXT",
            "ALTER TABLE scheduled ADD COLUMN sch_mentions TEXT",
            "ALTER TABLE scheduled ADD COLUMN sch_media TEXT",
            "ALTER TABLE scheduled ADD COLUMN sch_created INTEGER NOT NULL DEFAULT 0",
        ]),
        (name: "scheduled-2", statements: [
            // Überfälliges aus einem Backup (ScheduledMessage.held).
            "ALTER TABLE scheduled ADD COLUMN sch_held INTEGER NOT NULL DEFAULT 0",
        ]),
    ]

    /// Ganze Zeile schreiben (neu bzw. geändert).
    func saveScheduled(_ m: ScheduledMessage) {
        let mentions = m.mentions.isEmpty ? nil : (try? JSONEncoder().encode(m.mentions)).map { String(decoding: $0, as: UTF8.self) }
        try? db.execute("""
            INSERT OR REPLACE INTO scheduled(id, chat, text, send_at, sch_reply_to, sch_thread, sch_mentions, sch_media, sch_created, sch_held)
            VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, [
                .text(m.id), .text(m.chat), .text(m.text), .int(m.sendAt), .optionalText(m.replyTo), .optionalText(m.thread),
                .optionalText(mentions), .optionalText(m.media.map(ScheduledMedia.encode)), .int(m.createdAt), .bool(m.held),
            ])
    }

    static func scheduledRow(_ r: SQLiteDatabase.Row) -> ScheduledMessage {
        var s = ScheduledMessage(id: r.text("id") ?? "", chat: r.text("chat") ?? "", text: r.text("text") ?? "", sendAt: r.int("send_at"))
        s.replyTo = r.text("sch_reply_to")
        s.thread = r.text("sch_thread")
        s.mentions = r.text("sch_mentions").flatMap { try? JSONDecoder().decode([Mention].self, from: Data($0.utf8)) } ?? []
        s.media = ScheduledMedia.decode(r.text("sch_media"))
        s.createdAt = r.int("sch_created")
        s.held = r.bool("sch_held")
        return s
    }

    func scheduledMessage(_ id: String) -> ScheduledMessage? {
        ((try? db.query("SELECT * FROM scheduled WHERE id = ?", [.text(id)])) ?? []).first.map(Store.scheduledRow)
    }

    /// Text zum Senden beanspruchen: die Zeile löschen; false = war schon weg (ein anderer Durchlauf sendet sie).
    func claimScheduled(_ id: String) -> Bool {
        (try? db.transaction {
            try db.execute("DELETE FROM scheduled WHERE id = ?", [.text(id)])
            return db.changes > 0
        }) ?? false
    }

    /// Medien: nur ändern, wenn die Zeile noch den erwarteten Stand hat (Versuch zählen, erledigte Teile austragen).
    func replaceScheduledMedia(_ id: String, from old: ScheduledMedia, to new: ScheduledMedia) -> Bool {
        (try? db.transaction {
            try db.execute("UPDATE scheduled SET sch_media = ? WHERE id = ? AND sch_media = ?",
                           [.text(ScheduledMedia.encode(new)), .text(id), .text(ScheduledMedia.encode(old))])
            return db.changes > 0
        }) ?? false
    }
}
