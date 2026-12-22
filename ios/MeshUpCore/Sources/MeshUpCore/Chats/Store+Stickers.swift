import Foundation

/// Ein eigener Sticker (StickerEntity der App): Medium (WebP/PNG/GIF/JPEG bzw. Lottie), Emoji, Favorit, zuletzt benutzt.
public struct MySticker: Sendable, Equatable, Identifiable {
    /// SHA-256 des Mediums (hex) – wie Stickers.idOf.
    public var id: String
    public var mime: String
    public var emoji: String?
    public var favorite: Bool
    /// 0 = nicht in „Zuletzt benutzt“.
    public var usedAt: Int64
    public var addedAt: Int64

    public var lottie: Bool { mime == StickerPacking.lottieMime }
}

/// Ein eigenes Sticker-Paket (StickerPackEntity): selbst angelegt oder aus einer geteilten Paketkarte hinzugefügt.
public struct MyStickerPack: Sendable, Equatable, Identifiable {
    public var id: String
    public var name: String
    public var publisher: String?
    /// Sticker-IDs in Paket-Reihenfolge.
    public var stickers: [String]
    public var position: Int
    public var createdAt: Int64 = 0
}

/// Eigene Sticker und Pakete (Migrationen „stickers-…“, angehängt an chatMigrations in Store+Chats.swift).
extension Store {
    static let stickerMigrations: [(name: String, statements: [String])] = [
        (name: "stickers-1", statements: [
            """
            CREATE TABLE IF NOT EXISTS my_stickers(
              id TEXT PRIMARY KEY, mime TEXT NOT NULL, data BLOB NOT NULL, emoji TEXT, favorite INTEGER NOT NULL DEFAULT 0,
              used_at INTEGER NOT NULL DEFAULT 0, added_at INTEGER NOT NULL)
            """,
            """
            CREATE TABLE IF NOT EXISTS my_sticker_packs(
              id TEXT PRIMARY KEY, name TEXT NOT NULL, publisher TEXT, position INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)
            """,
            """
            CREATE TABLE IF NOT EXISTS my_sticker_pack_items(
              pack TEXT NOT NULL, sticker TEXT NOT NULL, position INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(pack, sticker))
            """,
        ]),
        // Standbild eines Lottie-Stickers (mitgeliefert bzw. hier gezeichnet).
        (name: "stickers-2", statements: ["ALTER TABLE my_stickers ADD COLUMN st_still BLOB"]),
    ]

    private static func sticker(_ r: SQLiteDatabase.Row) -> MySticker {
        MySticker(id: r.text("id") ?? "", mime: r.text("mime") ?? "", emoji: r.text("emoji"), favorite: r.bool("favorite"),
                  usedAt: r.int("used_at"), addedAt: r.int("added_at"))
    }

    public func myStickers() -> [MySticker] {
        ((try? db.query("SELECT id, mime, emoji, favorite, used_at, added_at FROM my_stickers ORDER BY added_at DESC")) ?? []).map(Store.sticker)
    }

    public func mySticker(_ id: String) -> MySticker? {
        (try? db.query("SELECT id, mime, emoji, favorite, used_at, added_at FROM my_stickers WHERE id = ?", [.text(id)]))?.first.map(Store.sticker)
    }

    public func myStickerData(_ id: String) -> Data? {
        (try? db.query("SELECT data FROM my_stickers WHERE id = ?", [.text(id)]))?.first?.blob("data")
    }

    /// Standbild eines Lottie-Stickers; nil = noch keins.
    func myStickerStill(_ id: String) -> Data? {
        (try? db.query("SELECT st_still FROM my_stickers WHERE id = ?", [.text(id)]))?.first?.blob("st_still")
    }

    func setMyStickerStill(_ id: String, _ still: Data) {
        try? db.execute("UPDATE my_stickers SET st_still = ? WHERE id = ?", [.blob(still), .text(id)])
    }

    /// Neu anlegen bzw. vorhandenen behalten; ein mitgegebenes Emoji bzw. Standbild ersetzt ein fehlendes.
    func insertMySticker(id: String, mime: String, data: Data, emoji: String?, favorite: Bool, at: Int64, still: Data? = nil) {
        try? db.execute("INSERT OR IGNORE INTO my_stickers(id, mime, data, emoji, favorite, added_at) VALUES(?, ?, ?, ?, ?, ?)",
                        [.text(id), .text(mime), .blob(data), emoji.map { .text($0) } ?? .null, .bool(favorite), .int(at)])
        if let still { try? db.execute("UPDATE my_stickers SET st_still = ? WHERE id = ? AND st_still IS NULL", [.blob(still), .text(id)]) }
        if let emoji { try? db.execute("UPDATE my_stickers SET emoji = ? WHERE id = ? AND (emoji IS NULL OR emoji = '')", [.text(emoji), .text(id)]) }
        if favorite { try? db.execute("UPDATE my_stickers SET favorite = 1 WHERE id = ?", [.text(id)]) }
    }

    func setMyStickerFavorite(_ id: String, _ on: Bool) {
        try? db.execute("UPDATE my_stickers SET favorite = ? WHERE id = ?", [.bool(on), .text(id)])
    }

    func setMyStickerEmoji(_ id: String, _ emoji: String?) {
        try? db.execute("UPDATE my_stickers SET emoji = ? WHERE id = ?", [emoji.map { .text($0) } ?? .null, .text(id)])
    }

    func setMyStickerUsed(_ id: String, at: Int64) {
        try? db.execute("UPDATE my_stickers SET used_at = ? WHERE id = ?", [.int(at), .text(id)])
    }

    func deleteMySticker(_ id: String) {
        _ = try? db.transaction {
            try db.execute("DELETE FROM my_sticker_pack_items WHERE sticker = ?", [.text(id)])
            try db.execute("DELETE FROM my_stickers WHERE id = ?", [.text(id)])
        }
    }

    /// Räumt weg, was nichts mehr hält: kein Favorit, in keinem Paket, nicht unter den zuletzt benutzten. Eben erst Aufgenommenes
    /// bleibt – sein Paket kann noch unterwegs sein (StickerStore.sweep).
    func sweepMyStickers(now: Int64) {
        try? db.execute("""
            DELETE FROM my_stickers WHERE favorite = 0 AND added_at < ? AND id NOT IN (SELECT sticker FROM my_sticker_pack_items)
              AND id NOT IN (SELECT id FROM my_stickers WHERE used_at > 0 ORDER BY used_at DESC LIMIT 30)
            """, [.int(now - 10 * 60_000)])
    }

    private func pack(_ r: SQLiteDatabase.Row) -> MyStickerPack {
        let id = r.text("id") ?? ""
        let items = ((try? db.query("SELECT sticker FROM my_sticker_pack_items WHERE pack = ? ORDER BY position, sticker", [.text(id)])) ?? [])
            .compactMap { $0.text("sticker") }
        return MyStickerPack(id: id, name: r.text("name") ?? "", publisher: r.text("publisher"), stickers: items, position: Int(r.int("position")),
                             createdAt: r.int("created_at"))
    }

    /// Auch mit Stickern, deren Medium hier (noch) fehlt – etwa eben erst abgeglichen.
    func myStickerPacks() -> [MyStickerPack] {
        ((try? db.query("SELECT id, name, publisher, position, created_at FROM my_sticker_packs ORDER BY position, created_at")) ?? []).map(pack)
    }

    func myStickerPack(_ id: String) -> MyStickerPack? {
        (try? db.query("SELECT id, name, publisher, position, created_at FROM my_sticker_packs WHERE id = ?", [.text(id)]))?.first.map(pack)
    }

    func insertMyStickerPack(id: String, name: String, publisher: String?, at: Int64) {
        let next = ((try? db.query("SELECT COALESCE(MAX(position), -1) + 1 AS n FROM my_sticker_packs"))?.first?.int("n")) ?? 0
        try? db.execute("INSERT OR IGNORE INTO my_sticker_packs(id, name, publisher, position, created_at) VALUES(?, ?, ?, ?, ?)",
                        [.text(id), .text(name), publisher.map { .text($0) } ?? .null, .int(next), .int(at)])
    }

    func renameMyStickerPack(_ id: String, _ name: String) {
        try? db.execute("UPDATE my_sticker_packs SET name = ? WHERE id = ?", [.text(name), .text(id)])
    }

    func renameMyStickerPack(_ id: String, _ name: String, publisher: String?) {
        try? db.execute("UPDATE my_sticker_packs SET name = ?, publisher = ? WHERE id = ?", [.text(name), publisher.map { .text($0) } ?? .null, .text(id)])
    }

    /// Reihenfolge der Pakete neu setzen.
    func orderMyStickerPacks(_ ids: [String]) {
        _ = try? db.transaction {
            for (i, id) in ids.enumerated() { try db.execute("UPDATE my_sticker_packs SET position = ? WHERE id = ?", [.int(Int64(i)), .text(id)]) }
        }
    }

    /// Inhalt eines Pakets ersetzen.
    func setMyStickerPackItems(_ pack: String, _ stickers: [String]) {
        _ = try? db.transaction {
            try db.execute("DELETE FROM my_sticker_pack_items WHERE pack = ?", [.text(pack)])
            for (i, s) in stickers.enumerated() {
                try db.execute("INSERT OR IGNORE INTO my_sticker_pack_items(pack, sticker, position) VALUES(?, ?, ?)", [.text(pack), .text(s), .int(Int64(i))])
            }
        }
    }

    func deleteMyStickerPack(_ id: String) {
        _ = try? db.transaction {
            try db.execute("DELETE FROM my_sticker_pack_items WHERE pack = ?", [.text(id)])
            try db.execute("DELETE FROM my_sticker_packs WHERE id = ?", [.text(id)])
        }
    }

    /// Ans Ende des Pakets; false = schon drin bzw. Paket voll.
    @discardableResult
    func addToMyStickerPack(_ pack: String, sticker: String, max: Int) -> Bool {
        let rows = (try? db.query("SELECT sticker FROM my_sticker_pack_items WHERE pack = ?", [.text(pack)])) ?? []
        guard rows.count < max, !rows.contains(where: { $0.text("sticker") == sticker }) else { return false }
        let next = ((try? db.query("SELECT COALESCE(MAX(position), -1) + 1 AS n FROM my_sticker_pack_items WHERE pack = ?", [.text(pack)]))?.first?.int("n")) ?? 0
        try? db.execute("INSERT OR IGNORE INTO my_sticker_pack_items(pack, sticker, position) VALUES(?, ?, ?)", [.text(pack), .text(sticker), .int(next)])
        return true
    }

    func removeFromMyStickerPack(_ pack: String, sticker: String) {
        try? db.execute("DELETE FROM my_sticker_pack_items WHERE pack = ? AND sticker = ?", [.text(pack), .text(sticker)])
    }

    /// Reihenfolge im Paket neu setzen.
    func orderMyStickerPack(_ pack: String, _ stickers: [String]) {
        _ = try? db.transaction {
            for (i, s) in stickers.enumerated() {
                try db.execute("UPDATE my_sticker_pack_items SET position = ? WHERE pack = ? AND sticker = ?", [.int(Int64(i)), .text(pack), .text(s)])
            }
        }
    }
}
