import Foundation

extension Store {
    /// Broadcast-Listen (nur auf diesem Gerät): Listen, Empfänger und die Spalte, die Original und Kopien verbindet.
    static let broadcastMigrations: [(name: String, statements: [String])] = [
        (name: "broadcast-1", statements: [
            """
            CREATE TABLE IF NOT EXISTS bc_lists(
              id TEXT PRIMARY KEY, name TEXT NOT NULL DEFAULT '', created_at INTEGER NOT NULL DEFAULT 0)
            """,
            """
            CREATE TABLE IF NOT EXISTS bc_members(
              list_id TEXT NOT NULL, key TEXT NOT NULL, position INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(list_id, key))
            """,
            "ALTER TABLE messages ADD COLUMN bc_id TEXT",
            "CREATE INDEX IF NOT EXISTS messages_bc_id ON messages(bc_id)",
        ]),
        // Medien einer Rundnachricht liegen nur einmal (beim Original); die Kopien finden sie über bc_id – auch ohne das Original.
        (name: "broadcast-2", statements: [
            "CREATE INDEX IF NOT EXISTS media_id ON media(id)",
            "CREATE INDEX IF NOT EXISTS attachments_id ON attachments(id)",
        ]),
    ]

    // ---------------------------------------------------------------- Listen

    func broadcastLists() -> [BroadcastInfo] {
        let rows = (try? db.query("SELECT * FROM bc_lists ORDER BY created_at")) ?? []
        return rows.compactMap { r in
            guard let id = r.text("id") else { return nil }
            return BroadcastInfo(id: id, name: r.text("name") ?? "", recipients: broadcastRecipients(id), createdAt: r.int("created_at"))
        }
    }

    func broadcastList(_ id: String) -> BroadcastInfo? {
        guard let r = (try? db.query("SELECT * FROM bc_lists WHERE id = ?", [.text(id)]))?.first else { return nil }
        return BroadcastInfo(id: id, name: r.text("name") ?? "", recipients: broadcastRecipients(id), createdAt: r.int("created_at"))
    }

    func broadcastRecipients(_ id: String) -> [String] {
        ((try? db.query("SELECT key FROM bc_members WHERE list_id = ? ORDER BY position, key", [.text(id)])) ?? []).compactMap { $0.text("key") }
    }

    func saveBroadcastList(_ list: BroadcastInfo) {
        try? db.transaction {
            try db.execute("""
                INSERT INTO bc_lists(id, name, created_at) VALUES(?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET name = excluded.name
                """, [.text(list.id), .text(list.name), .int(list.createdAt)])
            try db.execute("DELETE FROM bc_members WHERE list_id = ?", [.text(list.id)])
            for (i, key) in list.recipients.enumerated() {
                try db.execute("INSERT OR IGNORE INTO bc_members(list_id, key, position) VALUES(?, ?, ?)", [.text(list.id), .text(key), .int(Int64(i))])
            }
        }
    }

    /// Liste samt Originalen löschen; die Kopien in den Einzelchats bleiben (ohne Verbindung). Fotos und Anhänge, die Kopien noch
    /// zeigen, bleiben liegen (sie liegen nur beim Original) – das Aufräumen der Medien nimmt sie mit der letzten Kopie.
    func deleteBroadcastList(_ id: String) {
        try? db.transaction {
            try db.execute("DELETE FROM bc_members WHERE list_id = ?", [.text(id)])
            try db.execute("DELETE FROM bc_lists WHERE id = ?", [.text(id)])
            try db.execute("DELETE FROM messages WHERE chat = ?", [.text(id)])
            try db.execute("DELETE FROM media WHERE chat = ? AND NOT \(Store.copyShows("media"))", [.text(id)])
            try db.execute("DELETE FROM chats WHERE chat = ?", [.text(id)])
        }
    }

    // ---------------------------------------------------------------- Original und Kopien

    func setBroadcastId(chat: String, id: String, master: String) {
        try? db.execute("UPDATE messages SET bc_id = ? WHERE chat = ? AND id = ?", [.text(master), .text(chat), .text(id)])
    }

    /// SQL-Bedingung: Eine nicht gelöschte Kopie zeigt das Medium aus [table] (Zeile media bzw. attachments eines Originals).
    static func copyShows(_ table: String) -> String {
        "EXISTS (SELECT 1 FROM messages c WHERE c.bc_id = \(table).id AND c.chat != \(table).chat AND c.deleted = 0)"
    }

    /// Kopie mit Foto, dessen Bytes beim Original liegen: nur die Angaben an der Nachricht.
    func markImage(chat: String, id: String, width: Int, height: Int) {
        try? db.execute("UPDATE messages SET has_image = 1, image_width = ?, image_height = ? WHERE chat = ? AND id = ?",
                        [.int(Int64(width)), .int(Int64(height)), .text(chat), .text(id)])
    }

    /// Foto einer Kopie: die Bytes des Originals (in seiner Liste), auch wenn das Original schon gelöscht ist.
    func broadcastImage(chat: String, id: String) -> Data? {
        guard !BroadcastRules.isListId(chat) else { return nil }
        return (try? db.query("""
            SELECT md.data AS data FROM messages c JOIN media md ON md.id = c.bc_id
            WHERE c.chat = ? AND c.id = ? AND c.bc_id IS NOT NULL AND c.bc_id != c.id AND md.chat LIKE 'bc-%' LIMIT 1
            """, [.text(chat), .text(id)]))?.first?.blob("data")
    }

    /// Anhang einer Kopie (Ton, Vorschaubild, Einmal-Medium): der des Originals.
    func broadcastAttachment(chat: String, id: String, kind: String) -> Data? {
        guard !BroadcastRules.isListId(chat) else { return nil }
        return (try? db.query("""
            SELECT a.data AS data FROM messages c JOIN attachments a ON a.id = c.bc_id
            WHERE c.chat = ? AND c.id = ? AND c.bc_id IS NOT NULL AND c.bc_id != c.id AND a.kind = ? AND a.chat LIKE 'bc-%' LIMIT 1
            """, [.text(chat), .text(id), .text(kind)]))?.first?.blob("data")
    }

    /// Originale einer Liste, deren Kopien alle abgespielt bzw. geöffnet sind (Sprachnachricht, „Einmal ansehen“).
    func broadcastOpened(list: String) -> Set<String> {
        let rows = (try? db.query("""
            SELECT c.bc_id AS master, MIN(COALESCE(json_extract(c.media, '$.opened'), 0)) AS opened FROM messages c
            JOIN messages m ON m.chat = ? AND m.id = c.bc_id
            WHERE c.id != c.bc_id AND c.deleted = 0 AND m.media IS NOT NULL
            GROUP BY c.bc_id
            """, [.text(list)])) ?? []
        return Set(rows.compactMap { $0.int("opened") == 1 ? $0.text("master") : nil })
    }

    /// Kopien des Originals [master]: (Empfänger = Einzelchat, ID der Kopie, Status), ohne gelöschte.
    func broadcastCopies(_ master: String) -> [BroadcastDelivery] {
        let rows = (try? db.query("SELECT chat, id, status FROM messages WHERE bc_id = ? AND id != ? AND deleted = 0",
                                  [.text(master), .text(master)])) ?? []
        return rows.compactMap { r in
            guard let chat = r.text("chat"), let id = r.text("id") else { return nil }
            return BroadcastDelivery(recipient: chat, copyId: id, status: MessageStatus(rawValue: Int(r.int("status"))) ?? .pending)
        }
    }

    /// Sammelstatus je Original einer Liste (ID → Status), in einem Zug.
    func broadcastStatuses(list: String) -> [String: MessageStatus] {
        let rows = (try? db.query("""
            SELECT c.bc_id AS master, c.status AS status FROM messages c
            JOIN messages m ON m.chat = ? AND m.id = c.bc_id
            WHERE c.id != c.bc_id AND c.deleted = 0
            """, [.text(list)])) ?? []
        var byMaster = [String: [MessageStatus]]()
        for r in rows {
            guard let master = r.text("master") else { continue }
            byMaster[master, default: []].append(MessageStatus(rawValue: Int(r.int("status"))) ?? .pending)
        }
        return byMaster.compactMapValues(BroadcastRules.aggregate)
    }
}
