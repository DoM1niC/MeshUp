import Foundation

extension Store {
    /// Tabellen und Spalten des Bereichs Medien (Dateiangebote, P2P-Übertragung, Sticker …): benannte Schritte, je einmal ausgeführt (Store.migrateFeatures).
    static let mediaMigrations: [(name: String, statements: [String])] = [
        ("media-1", [
            // Medien einer Nachricht als JSON (MessageMedia) – Bytes getrennt, damit Listen schnell bleiben.
            "ALTER TABLE messages ADD COLUMN media TEXT",
            // Ton, Vorschaubilder, Einmal-Medien, Sticker-Pakete einer Nachricht (kind: audio, thumb, once, pack).
            "CREATE TABLE IF NOT EXISTS attachments(chat TEXT NOT NULL, id TEXT NOT NULL, kind TEXT NOT NULL, data BLOB, PRIMARY KEY(chat, id, kind))",
            // Dateien (FileTransfers der App): Manifest, Bitfeld der vorhandenen Blöcke, Stand.
            """
            CREATE TABLE IF NOT EXISTS files(
              file_id TEXT PRIMARY KEY, chat TEXT NOT NULL, message_id TEXT NOT NULL, name TEXT NOT NULL, mime TEXT NOT NULL,
              size INTEGER NOT NULL, chunk_size INTEGER NOT NULL, chunk_count INTEGER NOT NULL, key BLOB, hashes BLOB, have BLOB,
              have_count INTEGER NOT NULL DEFAULT 0, complete INTEGER NOT NULL DEFAULT 0, wanted INTEGER NOT NULL DEFAULT 0,
              own INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)
            """,
        ]),
    ]

    // ---------------------------------------------------------------- Medien einer Nachricht

    public func media(chat: String, id: String) -> MessageMedia? {
        guard let text = (try? db.query("SELECT media FROM messages WHERE chat = ? AND id = ?", [.text(chat), .text(id)]))?.first?.text("media") else {
            return nil
        }
        return Store.decodeMedia(text)
    }

    public func setMedia(chat: String, id: String, _ media: MessageMedia?) {
        try? db.execute("UPDATE messages SET media = ? WHERE chat = ? AND id = ?", [Store.mediaText(media), .text(chat), .text(id)])
    }

    /// Medien ändern (nichts, wenn die Nachricht keine hat); false = unbekannt.
    @discardableResult
    func updateMedia(chat: String, id: String, _ change: (inout MessageMedia) -> Void) -> Bool {
        (try? db.transaction {
            guard var m = media(chat: chat, id: id) else { return false }
            change(&m)
            setMedia(chat: chat, id: id, m)
            return true
        }) ?? false
    }

    static func decodeMedia(_ text: String?) -> MessageMedia? {
        guard let text, let data = text.data(using: .utf8) else { return nil }
        return try? JSONDecoder().decode(MessageMedia.self, from: data)
    }

    static func mediaText(_ media: MessageMedia?) -> V {
        guard let media, media != MessageMedia(), let data = try? JSONEncoder().encode(media) else { return .null }
        return .text(String(decoding: data, as: UTF8.self))
    }

    func setReceivedAt(chat: String, id: String, _ at: Int64) {
        try? db.execute("UPDATE messages SET received_at = ? WHERE chat = ? AND id = ?", [.int(at), .text(chat), .text(id)])
    }

    /// Ankunftszeit einer neuen Nachricht in [chat]: [now], aber nicht vor den Teilen eines Albums, die dem ersten um ihren Index in
    /// Millisekunden vorausgehen (setReceivedAt) – sonst stünde der Text, der gleich danach kommt, zwischen den Fotos. Weiter voraus
    /// Liegendes (Uhr verstellt) zählt nicht.
    func arrivalTime(chat: String, now: Int64) -> Int64 {
        let r = (try? db.query("SELECT MAX(received_at) AS t FROM messages WHERE chat = ? AND received_at > ? AND received_at <= ?",
                               [.text(chat), .int(now), .int(now + Store.albumLeadMs)]))?.first
        return max(now, r?.int("t") ?? now)
    }

    /// So weit gehen Albumteile höchstens vor.
    static let albumLeadMs = Int64(Messenger.maxAlbum)

    /// Ein schon empfangenes Teil desselben Albums in diesem Chat: (Zeit, Index) – für die Reihenfolge der späteren Teile.
    func albumMember(chat: String, albumId: String, outgoing: Bool) -> (receivedAt: Int64, index: Int)? {
        guard let r = (try? db.query("""
            SELECT received_at, json_extract(media, '$.album.index') AS idx FROM messages
            WHERE chat = ? AND outgoing = ? AND json_extract(media, '$.album.id') = ? ORDER BY received_at LIMIT 1
            """, [.text(chat), .bool(outgoing), .text(albumId)]))?.first else { return nil }
        return (r.int("received_at"), Int(r.int("idx")))
    }

    /// Nachrichten mit Medien eines Chats, deren Medien [match] erfüllen (nur die neuesten [limit]).
    func messagesWithMedia(chat: String, outgoing: Bool? = nil, limit: Int = 200, where match: (MessageMedia) -> Bool) -> [(id: String, media: MessageMedia)] {
        var sql = "SELECT id, media FROM messages WHERE chat = ? AND media IS NOT NULL"
        var params: [V] = [.text(chat)]
        if let outgoing {
            sql += " AND outgoing = ?"
            params.append(.bool(outgoing))
        }
        sql += " ORDER BY received_at DESC LIMIT ?"
        params.append(.int(Int64(limit)))
        return ((try? db.query(sql, params)) ?? []).compactMap { r in
            guard let m = Store.decodeMedia(r.text("media")), match(m), let id = r.text("id") else { return nil }
            return (id, m)
        }
    }

    // ---------------------------------------------------------------- Anhänge (Bytes)

    func setAttachment(chat: String, id: String, kind: String, _ data: Data) {
        try? db.execute("INSERT OR REPLACE INTO attachments(chat, id, kind, data) VALUES(?, ?, ?, ?)", [.text(chat), .text(id), .text(kind), .blob(data)])
    }

    public func attachment(chat: String, id: String, kind: String) -> Data? {
        (try? db.query("SELECT data FROM attachments WHERE chat = ? AND id = ? AND kind = ?", [.text(chat), .text(id), .text(kind)]))?.first?.blob("data")
            ?? broadcastAttachment(chat: chat, id: id, kind: kind)
    }

    func deleteAttachment(chat: String, id: String, kind: String) {
        try? db.execute("DELETE FROM attachments WHERE chat = ? AND id = ? AND kind = ?", [.text(chat), .text(id), .text(kind)])
    }

    /// Foto-Bytes einer Nachricht entfernen (Einmal-Medien nach dem Ansehen).
    func deleteImage(chat: String, id: String) {
        try? db.execute("DELETE FROM media WHERE chat = ? AND id = ?", [.text(chat), .text(id)])
        try? db.execute("UPDATE messages SET has_image = 0 WHERE chat = ? AND id = ?", [.text(chat), .text(id)])
    }

    static let storyFileGraceMs: Int64 = 3_600_000

    /// Anhänge und Fotos, deren Nachricht es nicht mehr gibt (für mich gelöscht, abgelaufen); liefert die verwaisten Datei-IDs.
    func sweepOrphanedMedia(now: Int64 = Store.now()) -> [String] {
        // Medien eines Originals bleiben, solange eine Kopie sie zeigt (Rundnachrichten, Store.copyShows).
        try? db.execute("""
            DELETE FROM attachments WHERE NOT EXISTS (SELECT 1 FROM messages m WHERE m.chat = attachments.chat AND m.id = attachments.id)
              AND NOT \(Store.copyShows("attachments"))
            """)
        try? db.execute("DELETE FROM media WHERE NOT EXISTS (SELECT 1 FROM messages m WHERE m.chat = media.chat AND m.id = media.id) AND NOT \(Store.copyShows("media"))")
        // Für alle gelöschte Nachrichten behalten ihre Zeile, aber nicht ihre Medien.
        try? db.execute("DELETE FROM attachments WHERE EXISTS (SELECT 1 FROM messages m WHERE m.chat = attachments.chat AND m.id = attachments.id AND m.deleted = 1)")
        try? db.execute("UPDATE messages SET media = NULL WHERE deleted = 1 AND media IS NOT NULL")
        // Kopien mit demselben Manifest in anderen Chats (Weiterleiten, Teilen an mehrere Chats: sendFileCopy) halten die Datei
        // ebenfalls – geprüft nur für die wenigen Kandidaten, deren eigener Chat sie nicht mehr nennt; ebenso Kopien einer
        // Rundnachricht (bc_id). Dateien des Feeds („feed:<ID>“) räumt der Feed selbst auf (Store.orphanedFeedFiles). Videos in
        // Status („story:<ID>“) leben so lange wie ihr Status; angemeldet wird die Datei kurz vor ihm, daher die Schonfrist.
        let rows = (try? db.query("""
            SELECT file_id FROM files f WHERE f.message_id NOT LIKE 'feed:%' AND NOT EXISTS (
              SELECT 1 FROM messages m WHERE m.chat = f.chat AND m.media IS NOT NULL AND
                (json_extract(m.media, '$.file.fileId') = f.file_id OR json_extract(m.media, '$.stickerPack.fileId') = f.file_id))
              AND NOT EXISTS (SELECT 1 FROM messages m2 WHERE m2.chat != f.chat AND m2.media IS NOT NULL AND instr(m2.media, f.file_id) > 0)
              AND NOT EXISTS (SELECT 1 FROM messages c WHERE c.bc_id = f.message_id AND c.chat != f.chat AND c.deleted = 0)
              AND NOT (f.message_id LIKE 'story:%' AND (f.created_at > ? OR EXISTS (SELECT 1 FROM stories s WHERE 'story:' || s.id = f.message_id)))
            """, [.int(now - Store.storyFileGraceMs)])) ?? []
        return rows.compactMap { $0.text("file_id") }
    }

    // ---------------------------------------------------------------- Dateien

    struct FileRow: Sendable {
        var fileId: String
        var chat: String
        var messageId: String
        var name: String
        var mime: String
        var size: Int64
        var chunkSize: Int
        var chunkCount: Int
        var key: Data
        var hashes: Data
        var have: Data
        var haveCount: Int
        var complete: Bool
        var wanted: Bool
        var own: Bool
        var createdAt: Int64
    }

    func insertFile(_ f: FileRow) -> Bool {
        do {
            try db.execute("""
                INSERT OR IGNORE INTO files(file_id, chat, message_id, name, mime, size, chunk_size, chunk_count, key, hashes, have, have_count,
                                            complete, wanted, own, created_at)
                VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, [
                    .text(f.fileId), .text(f.chat), .text(f.messageId), .text(f.name), .text(f.mime), .int(f.size), .int(Int64(f.chunkSize)),
                    .int(Int64(f.chunkCount)), .blob(f.key), .blob(f.hashes), .blob(f.have), .int(Int64(f.haveCount)), .bool(f.complete),
                    .bool(f.wanted), .bool(f.own), .int(f.createdAt),
                ])
            return db.changes > 0
        } catch {
            return false
        }
    }

    func file(_ fileId: String) -> FileRow? {
        (try? db.query("SELECT * FROM files WHERE file_id = ?", [.text(fileId)]))?.first.map(Store.fileRow)
    }

    func wantedIncompleteFiles() -> [String] {
        ((try? db.query("SELECT file_id FROM files WHERE wanted = 1 AND complete = 0")) ?? []).compactMap { $0.text("file_id") }
    }

    func updateFileHave(_ fileId: String, have: Data, count: Int, complete: Bool) {
        try? db.execute("UPDATE files SET have = ?, have_count = ?, complete = ? WHERE file_id = ?",
                        [.blob(have), .int(Int64(count)), .bool(complete), .text(fileId)])
    }

    func setFileWanted(_ fileId: String, _ wanted: Bool) {
        try? db.execute("UPDATE files SET wanted = ? WHERE file_id = ?", [.bool(wanted), .text(fileId)])
    }

    func setFileHashes(_ fileId: String, _ hashes: Data) {
        try? db.execute("UPDATE files SET hashes = ? WHERE file_id = ?", [.blob(hashes), .text(fileId)])
    }

    func deleteFile(_ fileId: String) {
        try? db.execute("DELETE FROM files WHERE file_id = ?", [.text(fileId)])
    }

    private static func fileRow(_ r: SQLiteDatabase.Row) -> FileRow {
        FileRow(
            fileId: r.text("file_id") ?? "", chat: r.text("chat") ?? "", messageId: r.text("message_id") ?? "", name: r.text("name") ?? "",
            mime: r.text("mime") ?? "", size: r.int("size"), chunkSize: Int(r.int("chunk_size")), chunkCount: Int(r.int("chunk_count")),
            key: r.blob("key") ?? Data(), hashes: r.blob("hashes") ?? Data(), have: r.blob("have") ?? Data(), haveCount: Int(r.int("have_count")),
            complete: r.bool("complete"), wanted: r.bool("wanted"), own: r.bool("own"), createdAt: r.int("created_at")
        )
    }

    // ---------------------------------------------------------------- Umschläge für Live-Standort

    /// Eigene Umschläge zu [messageId] (etwa „<id>#loc“) – ein neuerer Stand ersetzt sie.
    func envelopeIds(messageId: String) -> [String] {
        ((try? db.query("SELECT id FROM envelopes WHERE message_id = ?", [.text(messageId)])) ?? []).compactMap { $0.text("id") }
    }
}
