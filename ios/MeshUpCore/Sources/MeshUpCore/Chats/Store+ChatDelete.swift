import Foundation

/// Chat leeren und löschen im Speicher (ChatRepository.clearChat/deleteChat der App). Ein Einzelchat ist hier kein eigener
/// Eintrag, sondern ein Kontakt (gespeichert erscheint er auch ohne Nachrichten in der Liste, Store.chatSummaries) – gelöscht
/// merkt sich der Speicher ihn deshalb in cl_hidden_chats: Er fehlt in der Liste, bis eine neuere Nachricht kommt (wie die App
/// die Unterhaltung erst mit der nächsten Nachricht neu anlegt). Ebenso Netz-Chats, die die Bridge sonst immer zeigt.
extension Store {
    static let chatDeleteMigrations: [(name: String, statements: [String])] = [
        (name: "chatlist-1", statements: [
            // Gelöschte Chats (Einzel- und Netz-Chats) mit dem Zeitpunkt des Löschens.
            "CREATE TABLE IF NOT EXISTS cl_hidden_chats(chat TEXT PRIMARY KEY, at INTEGER NOT NULL)",
        ]),
    ]

    // ---------------------------------------------------------------- Gelöscht merken

    /// Gelöschte Chats mit dem Zeitpunkt des Löschens.
    func deletedChats() -> [String: Int64] {
        var out = [String: Int64]()
        for r in (try? db.query("SELECT chat, at FROM cl_hidden_chats")) ?? [] { out[r.text("chat") ?? ""] = r.int("at") }
        return out
    }

    /// Chat [chat] gilt als gelöscht (bis eine Nachricht nach [at] kommt).
    func markChatDeleted(_ chat: String, at: Int64) {
        try? db.execute("INSERT OR REPLACE INTO cl_hidden_chats(chat, at) VALUES(?, ?)", [.text(chat), .int(at)])
    }

    /// Wieder da (geleert, geöffnet oder neu angelegt).
    func unmarkChatDeleted(_ chat: String) {
        try? db.execute("DELETE FROM cl_hidden_chats WHERE chat = ?", [.text(chat)])
    }

    /// Gelöscht und seither ohne neue Nachricht?
    func isChatDeleted(_ chat: String) -> Bool {
        guard let at = (try? db.query("SELECT at FROM cl_hidden_chats WHERE chat = ?", [.text(chat)]))?.first?.int("at") else { return false }
        let newer = (try? db.query("SELECT 1 FROM messages WHERE chat = ? AND received_at > ? LIMIT 1", [.text(chat), .int(at)]))?.isEmpty == false
        return !newer
    }

    // ---------------------------------------------------------------- Leeren und löschen

    /// Neueste Nachricht eines Chats, die auch die anderen eigenen Geräte haben (keine Hinweise, die jedes Gerät selbst schreibt;
    /// MessageDao.latestSharedId der App).
    func latestSharedId(chat: String) -> String? {
        (try? db.query("SELECT id FROM messages WHERE chat = ? AND kind != 1 ORDER BY received_at DESC, rowid DESC LIMIT 1", [.text(chat)]))?
            .first?.text("id")
    }

    /// Alle Nachrichten eines Chats samt Markierungen, Zustellständen und „ungelesen“ (Medien räumt danach
    /// Messenger.cleanupMedia weg). Geplante Nachrichten, Einstellungen und Listen bleiben – wie beim Leeren in der App.
    func clearChatContent(_ chat: String) {
        _ = try? db.transaction {
            for sql in ["DELETE FROM messages WHERE chat = ?", "DELETE FROM starred WHERE chat = ?", "DELETE FROM receipts WHERE chat = ?",
                        "DELETE FROM group_receipts WHERE chat = ?", "UPDATE chat_flags SET unread_mark = 0 WHERE chat = ?",
                        "DELETE FROM cl_hidden_chats WHERE chat = ?"] {
                try db.execute(sql, [.text(chat)])
            }
        }
    }

    /// Was beim Löschen eines Chats sonst noch an ihm hängt: geplante Nachrichten, Einstellungen (angeheftet, archiviert, stumm,
    /// Entwurf, Nachrichtendauer), Favorit und „ungelesen“, Sperre und die eigenen Listen (in der App fällt er aus allen – ohne
    /// Abgleich der Listen, auch auf den anderen Geräten löscht der Chat sich selbst heraus).
    func forgetChat(_ chat: String) {
        _ = try? db.transaction {
            for sql in ["DELETE FROM scheduled WHERE chat = ?", "DELETE FROM chats WHERE chat = ?", "DELETE FROM chat_flags WHERE chat = ?",
                        "DELETE FROM chat_locks WHERE chat = ?", "DELETE FROM chat_list_items WHERE chat = ?"] {
                try db.execute(sql, [.text(chat)])
            }
        }
    }

    // ---------------------------------------------------------------- Erwähnungen

    /// Chats mit ungelesener Erwähnung (persönlich bzw. „@alle“; ChatListRow.unreadMention der App); [me] = eigene Identität je
    /// Chat (Konto bzw. Pseudonym).
    func chatsWithUnreadMention(me: (String) -> String) -> Set<String> {
        let rows = (try? db.query("""
            SELECT chat, mentions FROM messages WHERE outgoing = 0 AND read = 0 AND deleted = 0 AND mentions IS NOT NULL AND mentions != ''
            """)) ?? []
        var out = Set<String>()
        for r in rows {
            guard let chat = r.text("chat"), !out.contains(chat), let text = r.text("mentions"),
                  let list = try? JSONDecoder().decode([Mention].self, from: Data(text.utf8)) else { continue }
            let self_ = me(chat)
            if list.contains(where: { $0.id == self_ || $0.id == Mention.all }) { out.insert(chat) }
        }
        return out
    }
}
